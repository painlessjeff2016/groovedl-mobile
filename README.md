# GrooveDL Mobile — Android prototype

A standalone Kotlin/Media3 player for the user's configured Eclipse/Tido account. Android 8.0+; phone playback and an Android Auto media-browser service. No LMS connection, Spotify, or Apple Music account is required.

The current alpha includes lyrics, GitHub update checks and personal mixes/radios. It has search (songs/artists/albums/playlists), artist releases, album/playlist tracks, artwork, a playback queue, seeking, provider quality options, local favourites/saved albums, recent plays, background playback, media notifications and Android Auto browsing/search. It also builds Daily Mixes from local favourites and sustained listening, with deeper cuts from those artists.

## Connect your Google-backed Eclipse account

Google sign-in belongs in the system browser. Eclipse's current sign-in page does not advertise a callback for third-party Android applications; this alpha does not impersonate Eclipse's own app or register its URL scheme. An already authenticated GrooveDL desktop session can be imported instead.

On your desktop, with GrooveDL signed in:

```sh
python3 tools/export_profile.py --output "$HOME/Downloads/groovedl-private-setup.json"
```

Transfer that file privately to your phone (for example over USB). In GrooveDL Mobile, choose **Account → Import private setup**. The app verifies the session with Eclipse and stores the full profile encrypted with Android Keystore. Delete the transferred setup file afterwards: it contains an account session and must never be shared or committed. Passwords are not exported or collected. Account → Open Eclipse website opens the system browser for account management; it does not pretend to complete an unsupported callback.

Quality settings apply to streams resolved afterwards. Expiring URLs are resolved when each track's MediaSource is prepared rather than when an entire album is queued. Addon tokens are sent only to the exact configured addon HTTPS origin, including its media proxy; redirects to other origins have those headers stripped. Account bearer tokens go only to Eclipse's own authentication API.

## Android Auto

The app exposes a Media3 `MediaLibraryService` and the Android Auto media manifest declaration. The car gets Favourites, Recently played, Saved albums and Last queue, with search callbacks for the host's search/voice actions. Sign-in and setup happen on the phone.

A development APK may require Android Auto developer mode and its **Unknown sources** option to appear. This is a sideloaded prototype, not a Google Play approved release. The instrumented browser/service tests have passed in an Android emulator. It does not replace testing on your phone and head unit. Exact codec, gapless and stream compatibility must be verified on the target device; encrypted formats are rejected.

## Development

JDK 21 and Android SDK platform `android-37.0`:

```sh
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

The workflow builds a development APK and uploads validation reports. It contains no account data or private provider preset. Debug signing is for testing; stable release signing is not configured yet. Gradle wrapper files retain their upstream Apache 2.0 notices. Application code is MIT licensed.

## Validation for 0.1.0-alpha1

- Local debug APK and instrumented-test APK build successfully.
- Five JVM catalogue/profile/URL-policy tests and two Python exporter tests pass.
- Android lint passes with no errors; remaining warnings include English-only prototype strings and dependency-update suggestions.
- A read-only live API check verified the desktop session, obtained addon access, searched for Creed’s Torn, and resolved its unencrypted FLAC stream. No account data is included in the APK.
- Phone UI, native audio playback, the instrumented browser test, and a physical Android Auto head unit have not been exercised here. There is no connected device or hardware-accelerated emulator.

Offline downloads and a fresh interactive Google sign-in handoff are not part of this alpha.

## 0.1.0-alpha2 — stream container detection

Tido can report `codec: flac` while its URL returns a DASH MPD and omits the `manifest` field. Alpha1 consequently selected a progressive-file source and could fail with `ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED`. Alpha2 probes at most 4096 response bytes through the same origin-scoped authenticated client before selecting DASH, HLS, MP4, or progressive audio. It also rejects HTML/JSON error responses. A server rejecting the prefix Range request is retried without Range, still with a bounded read.

The original alpha1 development signing key was stored under `/tmp` and is no longer available. Alpha2 uses a new development key, so Android cannot install it over alpha1. Uninstalling alpha1 removes its local login, favourites, and saved albums; reimport the private account setup after installing alpha2. Future builds here retain their development key in the ignored `.signing` directory. Preserve that directory if you need compatible updates. Gradle reuses the retained key when it is present.

For local development, set `ANDROID_USER_HOME="$PWD/.local-build/android-user"` when invoking Gradle. No private key, account file, or build cache belongs in source control.

Alpha2 validation: the local APK build, all 14 JVM tests (including nine new stream-format regressions), two exporter tests, and Android lint pass. A live range request reproduced the omitted manifest flag and confirmed the response is `application/dash+xml`, not a raw FLAC file. Playback on the phone still requires user verification.

## 0.1.0-alpha3 — Now Playing and library refresh

The phone interface now has Library/Search/Queue navigation, album artwork grids, a persistent mini-player, and an expanded Now Playing view with artwork, seeking, favourites, shuffle/repeat, and queue access. The dark palette uses a coral accent and native vector controls. Artwork is cached and decoded at sizes appropriate to thumbnails or the expanded cover.

Current stream quality is displayed in the mini-player and Now Playing. Tap the quality pill for codec, source bit depth/sample rate, channels, transport, and stream bitrate when supplied by the selected audio format. Unavailable values are omitted; compressed FLAC bitrate is never calculated from PCM properties. Lossy formats do not show a fictitious PCM bit depth. These are source properties, not a promise about Android's final audio output.

Quality belongs to each prepared queue occurrence and is sent to the controller with the active media ID. Changing the preference does not relabel already buffered audio. Android Auto continues to use the same service. This APK retains alpha2's signing key and can update alpha2 without uninstalling or clearing account/library data.

Validation: 21 JVM tests, Android lint without errors, and two on-device instrumentation tests (media-library browsing and quality metadata isolation) pass. The redesigned native screens and live Tido FLAC playback were inspected in an Android 15 emulator. No physical phone or car head-unit verification was performed here.

## 0.1.0-alpha4 — personal Daily Mixes

Library now offers up to three Daily Mixes, up to 30 tracks each. The first balances your tastes; additional mixes focus on parts of that profile. Favourites and sustained listening seed the selection, then bounded Tido catalogue searches add deeper cuts from those artists. Alternate album editions with the same artist/title and duplicate IDs are filtered; the mixes do not repeat recordings across the same generated set. No new recommendation service or account is required.

Listening is measured in the shared phone/Android Auto playback service: 30 actual playing seconds, or half a short track (at least one second), qualifies a play. Paused/buffering time, seeking forward, and merely queueing songs earn no credit. Repeat plays count as separate occurrences. A bounded history of 1,000 qualified plays is stored locally; older signals lose weight and events older than 90 days are ignored. The older app's unique Recently played list provides weak upgrade seeds for 30 days, because full historical play counts did not previously exist. New quick skips do not become taste seeds. Favourites alone can create a starter mix; no signals produces guidance instead of invented personal recommendations.

Today's cached tracklists stay stable as you listen. They regenerate on the next local calendar day when Library or the Android Auto mix folder is opened. **Refresh** rebuilds today's set with current favourites/history and a new ordering. Catalogue failures retain a fuller cached set and throttle automatic retries; the phone explains partial refreshes. Cached tracklists remain browsable, but streaming audio still requires the network and a working Eclipse account. Tracklists contain canonical IDs and artwork metadata, never account tokens or expiring stream URLs.

The Android Auto **Daily Mixes** folder responds immediately from cache and refreshes in the background. Opening a mix browses its tracks; playing it expands into the usual canonical track queue. All stream resolution, quality controls, and current-quality display are retained. Taste weights and listening history stay on the phone; catalogue searches send artist queries as normal searches.

Validation: 40 JVM tests and eight Android instrumentation tests cover selection/deduplication, daily/manual rotation, sustained listening versus skips/pauses/repeats, cache persistence, upgrade seeds, history persistence, and media browsing. A populated browser test additionally verifies that generated mixes expand to the expected playable track queue without preparing network streams. Live catalogue samples for Creed, Metallica, and Angine de Poitrine were filtered and fed through the production engine; they produced 30, 23, 17-song mixes for visual testing. These sample tastes are test fixtures, not a claim to have read the user's phone library. No new dependencies were added.

The APK retains alpha3's signing key and updates in place.


## 0.1.0-alpha5 — saved mixes, radios and fixed Now Playing

Use **Save** on a Daily Mix or station, or the save action in Queue, to create a named playlist. Library → Saved playlists provides playback, rename and delete. Each playlist stores an independent snapshot of canonical tracks, including their order and repeated entries; refreshing mixes does not change it. Saved playlists also appear in the Android Auto browser. Limits are 100 playlists and 500 songs per playlist. These are saved tracklists, not offline audio downloads.

Track menus offer **Song radio** and **Artist radio**, with an additional radio action on artist pages. Selection runs locally using favourites, qualified listening and normal Tido artist catalogue searches. Song radios can include artists co-listened with the seed artist. No ChatGPT key, AI service or cloud recommendation generator is used.

**Continue playing** is optional and off by default, available in Settings and the track menu. With repeat off, it requests more radio tracks near the end of the queue and resumes if the queue ends before results arrive. Pausing, clearing/replacing the queue, seeking, or changing the setting invalidates an outstanding request. Catalogue/network failures leave the queue intact and report the problem.

Now Playing stays fixed vertically. Shuffle, previous, play/pause, next and repeat share one row; the duplicate queue button is removed. Artwork and font sizes remain unchanged. Metadata wraps when space permits and uses a horizontal marquee when necessary, preserving the complete title. Landscape uses two columns; exceptionally short windows place controls over a dimmed cover rather than reducing it.

Validation: 51 JVM tests and 15 Android emulator instrumentation tests pass, including playlist persistence across mix refreshes and the actual Now Playing layout at normal, small and landscape sizes. Android lint reports no errors. The continuation cancellation/selection logic is tested; uninterrupted live radio playback and a physical Android Auto head unit still require device verification. This APK retains alpha4's signing key and updates in place without clearing account or library data.


## 0.1.0-alpha6 — breathing room in Now Playing

Spare vertical space is now shared between metadata, quality, timeline and playback controls, with a bottom reserve. Short windows retain compact spacing and overflow marquees. Artist/album lines have clearer separation, the quality badge is more subdued, and transport buttons spread across the available width. Artwork, text sizes and touch targets are unchanged; Now Playing stays fixed vertically.

Validation: build, 51 JVM tests, 15 emulator instrumentation tests and Android lint pass. The updated layout check also confirms spare space between sections on a tall phone and transport controls spanning the available width. Signing matches alpha5 for installation in place.


## 0.1.0-alpha7 — lyrics and app updates

Tap the **lyrics icon** (text lines) in Now Playing's header, or choose **Lyrics** in the current song's menu. The separate view follows the playing song, highlights timed lines and follows seeks. Touch/scroll to read freely; **Follow lyrics** resumes automatic scrolling. Text-only lyrics remain selectable when timing is unavailable. Empty, instrumental and failed lookups have distinct messages; failed requests can be retried. The player itself remains fixed. Lyrics come from Eclipse's authenticated lyrics API using the existing account; Eclipse chooses the available source. No additional account or API key is required.

**Settings → App updates** controls automatic checks and preview builds (both initially enabled), provides a manual check and can install an already downloaded update. Automatic checks run on app open/resume, at most once every six hours, including while music is playing. This does not run a permanent background polling service. The app lists public [GitHub releases](https://github.com/painlessjeff2016/groovedl-mobile/releases), including prereleases when enabled, and chooses a newer Android version code. Updates require network access, download only after tapping Download and open Android's installer after confirmation. Android may first ask you to enable **Allow from this source**. Installation restarts the app and can interrupt playback; postpone it when convenient.

The download is bounded to the declared size (maximum 100 MiB), checked against SHA-256, then inspected for the same package ID, expected higher version and the exact currently installed signing key. GitHub requests use a separate unauthenticated client; Eclipse credentials never enter the updater. Only the dedicated update-cache directory is shared with Android's installer. The app cannot silently install itself. Keep the existing ignored `.signing/debug.keystore` safe: builds with another key cannot update these installed alphas. No signing keys, account profiles, tokens or local build caches belong in GitHub.

### Publishing future test builds

Increment `versionCode` and `versionName` in `app/build.gradle.kts`, build with the retained signing key and run validation. Update `RELEASE_NOTES.md`. The GitHub Actions workflow checks source and builds an ephemeral CI APK; it does **not** publish updates or hold the retained signing key. Installable test releases are published from the trusted local build machine.

With JDK 21 on PATH and `ANDROID_HOME` set, prepare the verified release assets locally:

```sh
python3 tools/publish_build.py app/build/outputs/apk/debug/app-debug.apk --notes-file RELEASE_NOTES.md
```

Add `--publish` to publish a new preview release in `painlessjeff2016/groovedl-mobile`. The helper verifies the APK and pinned public signing fingerprint, reads its actual version, generates `update.json` and a checksum, and uploads the APK. It never replaces an existing release. Future phones running alpha7+ discover these published builds; raw CI artifacts are not updates. `--stable` publishes to the stable channel. Account imports and test-only APK fixtures must never be attached.

Archive-verification instrumentation tests optionally use two locally generated APK fixtures under the emulator app's `cache/update-fixtures/`: a higher version signed with the retained key, and the same version signed with a disposable key. Never run fixture tests on a real phone. A fixture can be built with `-PgroovedlVersionCode=9 -PgroovedlVersionName=0.1.0-update-fixture`; do not publish it.

Alpha7 validation: 62 JVM tests, 19 Android emulator instrumentation tests, five Python helper tests, and Android lint without errors pass. Real archive checks accepted a newer same-key APK and rejected a different signer and a non-newer version. A read-only live Eclipse lookup for Metallica's track returned synced and plain lyrics. The emulator lyrics view opens/closes independently of playback. Physical phone installation and lyric timing still need user verification.


## 0.1.0-alpha8 — retain playback across reopening

The service restores a private playback checkpoint containing the complete canonical queue (including repeated track occurrences), current queue index, playhead position, radio seed per occurrence, shuffle traversal order and repeat setting. Reopening the screen while the audio service is alive reconnects to that same player. After the process has stopped, the queue is restored **paused**, without contacting Eclipse; Play prepares a fresh stream at the retained position. The existing catalogue duration is displayed before preparing audio. Expiring audio URLs, account credentials and previous stream-quality claims are never included in the checkpoint.

Queue changes, seeks, pause/state changes and service shutdown enqueue a checkpoint immediately. During active playback, it also saves every five seconds; an abrupt process kill can therefore lose the last few playing seconds. A single ordered disk writer and Android AtomicFile prevent old saves from overtaking later seeks/clears and retain the previous complete file on interrupted writes. Empty queues have explicit checkpoints so clearing the queue cannot bring back the older Last queue list. The file supports up to 10,000 occurrences / 4 MiB of metadata; failed reads/writes are logged without credentials. Disk writes stay off the audio/main thread.

On the first upgrade, an older Last queue list can be recovered at its first track and position zero: older builds did not store a current index or position. Subsequent sessions retain both. No account/library reset is needed. Signed preview builds are published to GitHub for in-app updates.

For emulator-only process-restart verification, run `PlaybackRestartProbe` with instrumentation argument `playback_stage=seed`, force-stop the app, run stage `verify`, then stage `clear`, force-stop again and run stage `empty`. It checks a duplicate-containing queue, exact saved occurrence/playhead, radio context, shuffle/repeat, the reopened Now Playing title and that a cleared queue does not resurrect legacy data. Never run these fixture stages on a real phone.

Alpha8 also serializes rolling Eclipse session renewal across lyrics and streams, reusing the verified session for five minutes. Independent renewals could otherwise reject one another as an account change. Safe provider/HTTP error details are sent through the media session; tap the failed quality pill in Now Playing to read them. Arbitrary exception messages and signed URLs are not exposed.

Alpha8 validation: 72 JVM tests, 23 Android emulator regression tests and five Python helper tests pass; Android lint has no errors. Four explicit process-restart stages passed (seed, force-stop/reopen verification, clear, force-stop/empty verification), including the reopened Now Playing title. A live Android test resolved/played Tido audio with the app foregrounded, then forced verification/addon-token cache expiry and completed lyrics and stream requests concurrently. Optional private account fixtures were removed from the isolated emulator; no credentials or signed audio URLs are packaged. No physical phone verification has been performed for this build, and the signed APK is available through GitHub releases.


## Distribution

Source: [painlessjeff2016/groovedl-mobile](https://github.com/painlessjeff2016/groovedl-mobile). Installable APKs and their update manifests are under [Releases](https://github.com/painlessjeff2016/groovedl-mobile/releases). Alpha releases use the preview channel; enable Preview builds in Settings → App updates. Starting with alpha7, the app can check and download these updates. Future requested builds should be validated and published to this repository with the retained local signing key. Publishing an APK never includes that private key or Eclipse account data.


## 0.1.0-alpha9 — a consistent icon and lyrics surface

The coral record-style G launcher icon now matches the app's plum/coral palette. Android adaptive icon masks and Android 13+ themed monochrome icons are supported, with a matching vector fallback. The native vector artwork scales cleanly without additional graphics dependencies.

Lyrics use a dedicated non-floating full-screen theme, removing the old inset dialog frame. A chevron closes the view; album artwork, a separate song/artist header with overflow marquees, and a plum gradient align it with Now Playing. Timed lines retain coral highlighting and following, with more generous typography/spacing and soft scroll-edge fades. The footer uses a compact follow pill alongside subdued source credit. Loading, unavailable, instrumental and retry states use the same visual language. Touching/scrolling still pauses following; the pill returns to the active line. Playback and its persisted session are unaffected by opening or closing lyrics.

Alpha9 validation: 72 JVM checks, nine focused emulator checks and five Python helper tests pass; final Android lint has zero errors. The lyrics UI checks verify a full-width window, no stock grey buttons, manual-scroll/follow switching and dismissal. Native previews of the adaptive icon and lyrics surface were visually inspected using synthetic metadata/lyrics. The final close-chevron revision was rechecked with both lyrics UI tests. The APK retains the existing update signing key. Physical-phone appearance remains to be verified by the user.


## 0.1.0-alpha10 — musical-note icon

The launcher mark is now a coral musical note on the existing plum background, replacing the G monogram. Adaptive, themed monochrome and vector fallback icons use the same note silhouette. This is an icon-only update; the alpha9 lyrics view and playback behaviour are retained.

Alpha10 validation: APK build and Android lint pass with zero errors. The note silhouette was visually checked from the same vector path used in the Android resources. The existing signing identity is retained for in-place updates.


## 0.1.0-alpha11 — artist and album links

Artist names in Now Playing, lyrics, album headers/cards and song-row metadata open the artist's release browser. Album names in Now Playing and song metadata open the album track list. The song options menu and full track-information dialog also provide **View artist** and **View album** when metadata is available. Opening these pages collapses the overlay into the main browser without replacing the queue or starting another track. Related pages use the Library browsing context, including when opened from Queue.

Album IDs and credited artist references are retained when supplied by the catalogue or known from the parent album/artist. They survive favourites, playlist and playback-checkpoint serialization while older rows remain compatible. Older name-only metadata uses exact normalized title/artist matching, preserving release-edition labels. Multiple matching artists/releases prompt a chooser. If album credit differs (for example, Various Artists compilations), up to five exact-title candidates are checked for the recording's actual ID. Missing metadata or no verified match produces guidance rather than opening an unrelated result.

Alpha11 validation: 82 JVM checks, 21 emulator regression checks and five Python helper tests pass; Android lint reports zero errors. A guarded live Android probe verified name-only artist/album lookup, compilation recording membership, opening the artist release page from Now Playing, View album from the song menu and the artist link from lyrics. The same queued recording and idle/paused session remained intact throughout. The temporary account fixture was removed from the isolated emulator. No physical-phone navigation verification was performed here.


## 0.1.0-alpha12 — favourite artists and mini-player taps

Use **Favourite artist** on the artist release page, or long-press an artist row to save/remove it. **Library → Favourite artists** provides direct discography shortcuts with the canonical catalogue IDs and artwork stored locally. It also appears as a browsable artist folder in Android Auto. Artist favourites are stored separately from favourite songs. Returning to a library collection refreshes its contents, so removing an artist on their page is reflected immediately when going back.

The mini-player's artist subtitle no longer intercepts taps. Title, artwork and subtitle taps open Now Playing; Play and Next retain their own controls. Artist links remain active in the expanded player and lyrics view. Blank row metadata does not intercept its parent row's tap either.

Alpha12 validation: 82 JVM checks, 26 emulator checks and five Python helper tests pass; Android lint reports zero errors. Native UI tests use a real pointer tap on the mini-player subtitle and verify that Now Playing expands while its artist link remains clickable. Artist tests cover saving/removing from the page, Library visibility, refreshed back navigation, stable IDs/artwork across store instances, same-name artists and isolation from song favourites. The media-browser test verifies the new artist folder. Test fixtures were limited to the isolated emulator.


## 0.1.0-alpha13 — favourite artists shape mixes

Daily Mix preferences now include explicit favourite artists alongside saved songs and qualified listening. Up to six favourite artists participate in a daily selection; the newest is retained and the others rotate deterministically when a larger collection is present. Saved artists receive explicit preference weight and reserved profile/query capacity. Catalogue tracks from them can form a mix without any favourite-song/listening seeds, and available saved-artist tracks receive anchors in selection. Requests remain bounded to six artist searches. Cached tracks from those artists can also support partial/offline catalogue failures; streaming still requires connectivity.

Mix snapshots include a fingerprint of explicit song/artist favourites. Adding/removing either bypasses the old daily cache and retry backoff; unchanged qualified listening still leaves today's list stable. A changed preference set is checked again before committing a generated mix, so stale work cannot overwrite it. Empty profiles have explicit cached snapshots instead of showing obsolete mixes. The home screen refreshes after taste changes.

Song/album favourite icons explicitly bind selected state, drawable and tint and repaint immediately. The album heart is no longer permanently outlined. Artist favourite buttons show an outline or filled heart alongside their label. The Now Playing heart tracks the current song even when the expanded view is hidden; an empty queue disables it.

Alpha13 validation: 88 JVM checks, 29 emulator regression checks and five helper tests pass; Android lint reports zero errors. A guarded live catalogue probe generated an artist-only mix with no favourite songs or listening history. Native tests verify same-day cache invalidation, cached artist-only seeds and removal, plus immediate selected/outline/filled-heart transitions for songs, artists and albums by rendering the actual drawables. Physical-phone results remain for user verification. Temporary account data was limited to the isolated emulator and removed.
