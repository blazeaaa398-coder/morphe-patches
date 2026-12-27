# BOS fork audit

## BOS v2.8.1 — merge upstream MorpheApp v2.8.0, no Morphe token API (2026-12-25)
- Upstream v2.7.0 -> v2.8.0 audited before merge (229 commits): YouTube /
  YouTube Music / Reddit fixes, Liquid glass (master setting default FALSE),
  MicroG support now targets Morphe MicroG 8.0 (app.morphe.android.gms),
  PoToken provider patch removed upstream. No new Android permissions in
  added lines; build changes are test dependencies/fixtures and version.
- NO Morphe token API in this fork: upstream API stream-spoofing mode, the
  official-patches statement and its injection hook are removed, the API
  entry is removed from the YouTube/Music setting arrays, and AboutRoutes
  never contacts api.morphe.software (static About fallback; version check
  uses GitHub raw only). The private token API is for official Morphe
  patches only. Defaults: YouTube MicroG stream spoofing = LOCAL on-device
  token, YouTube Music = DISABLED with 'Spoof video streams' setting on by
  default for Music only (off for YouTube), because local tokens do not
  work in Music. Existing saved settings are not rewritten except by the
  upstream migration logic.
- BOS privacy defaults preserved in conflicts: MicroG support patch
  default = false, remote auth off, MicroG update check opt-in (GitHub),
  spoof player-JS quack off, Ask Music / Casting / Discord RPC + animated
  artwork / lyrics AI off or empty, smart loudness off. New Reddit
  hide-pinned/logo and Restore old YouTube font settings default FALSE.
- YouTube glass navigation bar/miniplayer, Telegram-style glass option and
  stock top header kept; upstream Liquid glass is an additional opt-in
  (master FALSE) and does not change the approved look by default.
- Not device-tested. Candidate bundle only until device pass; keep old
  MicroG (app.revanced.android.gms) installed beside MicroG 8.0 until all
  patched apps are re-patched and verified.

## BOS v2.7.1 — merge upstream MorpheApp v2.7.0 (2026-12-23)
- Upstream v2.6.0 -> v2.7.0 audited before merge: no new trackers,
  analytics, permissions, native blobs, exec/classloader code or
  clipboard/token/location access. No .github workflow changes.
  Gradle: org.json + morphe-patches-library dev bump only.
- New network features are user-configured and off by default:
  Ask Music AI chat, AI lyrics (user API token, OpenRouter default
  endpoint), share-links lookups (Spotify/Deezer/Apple/ListenBrainz),
  ListenBrainz metadata (only with scrobbling on), settings
  auto-export (only after the user picks a folder; export can include
  sensitive settings such as API tokens). Spoof video streams now
  fetches current Edge/WebView version numbers from
  edgeupdates.microsoft.com / versionhistory.googleapis.com when a
  web client is used (cached; version lookup only).
- BOS privacy defaults preserved in conflicts (lyrics, RYD,
  post-translate, cast menu, watch-history domain check stay off).
  New Ask Music, Gemini Android Auto and Share links patches are
  default = false in this fork (AI/third-party opt-in), matching the
  existing privacy-defaults rule.
- YouTube glass navigation bar/miniplayer and stock top header kept;
  upstream navigation changes (Downloads/History buttons, hide
  account picture/settings button) merged under the glass code.
  Not device-tested.

- Discord Rich Presence is NOT selected by default in this fork. It sends
  playing video/song metadata to Discord, so enabling it is a conscious choice.
- SponsorBlock and DeArrow contact their own servers when enabled. Keep them
  only if that trade-off is wanted; they are not hidden trackers.
- Patch only original APKs from APKMirror. Audit every upstream diff before
  merging it into this fork.
- Privacy defaults (v2.6.1, 2026-12-17): third-party network services
  (SponsorBlock, DeArrow, Return YouTube Dislike, third-party lyrics,
  Discord, scrobbling, SoundProof, AiSList, animated artwork, Jam bridge,
  Redgifs, casting/UPnP, Android Auto third-party access), translation,
  AI features (Settings assistant, Ask), GmsCore, external PoToken/downloader,
  spoofing/signature bypass and debugging patches are opt-in (default off),
  as are their in-app master settings. No features removed. Privacy
  protections (hide ads, disable trackers) and local UI patches stay on.

- Privacy defaults pass 2 (v2.6.2, 2026-12-17): `GmsCore support`
  stays opt-in (default off for YouTube and YouTube Music), so by
  default nothing contacts GitHub for MicroG. Even when the patch is
  selected, the automatic MicroG update check (which fetched
  raw.githubusercontent.com/MorpheApp/MicroG-RE on launch) now only
  runs if the new `Check for MicroG updates` switch in MicroG
  settings is turned on; it starts off. The About-screen fetch is
  unchanged: it only runs when the user taps there.

## BOS v2.6.3 — YouTube glass refraction (2026-12-17)
- GlassCapsuleDrawable: backdrop (app blurred background or host backdrop) is
  recorded into a RenderNode and drawn through an AGSL RuntimeShader that bends
  the blurred content near the capsule edge, splits red/blue slightly and adds
  a specular rim — liquid glass like the Instagram bar. Android 13+ only,
  fail-open: any shader/node failure latches off and the backdrop draws plain.
- YouTube blur tint lightened (dark 0.40 -> 0.26, light 0.50 -> 0.36 max alpha)
  so more of the blurred content shows.
- Local rendering only: no network, clipboard, identifiers or permissions added.

## BOS v2.6.4 — YouTube pill like Instagram (2026-12-17)
- Round ends default ON (full pill, radius = half height).
- Glass much clearer: blur tint dark 0.26 -> 0.10, light 0.36 -> 0.16;
  capsule fill alphas roughly halved; rim thicker (2dp) and brighter;
  selected indicator stronger (0.15 -> 0.30 white).
- Refraction much stronger: bezel 0.42h -> 0.58h, bend strength
  0.16h -> 0.34h, chromatic split 1.45/0.55, saturation x1.30,
  specular + edge glow in shader. Fail-open unchanged.
- Local rendering only: no network, clipboard, identifiers or permissions.

## v2.6.5 (2026-12-18) — YouTube glass reverted to v2.6.3

Bos judged the stronger v2.6.4 Instagram-style pill worse and asked to revert. GlassCapsuleDrawable, YouTubeGlassNavigationBar and Settings restored byte-for-byte from v2.6.3 (bd5f54c8): moderate edge refraction, blur tint dark 0.26 / light 0.36, Round default as in v2.6.3. Local rendering only, no network/trackers/data added.

## BOS v2.6.6 — Telegram-style glass, header fade, diagnostic dump (2026-12-19)

All new switches are off by default; the moderate v2.6.3 glass Bos approved
is unchanged while they are off. No network, clipboard, identifiers,
permissions or trackers added. Local rendering and one local text file only.

- Telegram-style glass bar (new switch + blur slider, default 28dp): the bar
  blurs the page behind it itself (GlassBackdrop, saturation 1.5 -> 1.9)
  instead of using the app blurred background, round ends, 16dp side room,
  stronger AGSL edge refraction (bezel 0.42h -> 0.55h, bend 0.16h -> 0.26h),
  springy selected indicator (~330ms, light overshoot) and a selected icon
  pop to 1.08 and back. Redrawn on scroll like the Music bar/miniplayer, so
  it costs more frames while scrolling; any backdrop failure latches back
  to the app background. Shorts/dark player keeps the stock dark bar.
  The glass miniplayer follows the same style: same blur slider and
  saturation, full pill corners. It stays a separate capsule above the bar
  (YouTube player layout), not one merged dock like Music, and there is no
  scroll-collapse to circles.
- Header fade away (new switch): non-touchable gradient strip below the top
  header (under the sticky chips when present) dissolving content into the
  header color, Apple scroll-edge style. Header, logo and search untouched;
  hidden over Shorts and maximized/fullscreen video. Off + restart = stock.
- Glass bar diagnostic dump (new switch): writes
  youtube-bar-dump-<date-time>.txt to Downloads via MediaStore (no
  permission), at most 5 files kept. Contents: bar/header view hierarchy
  (classes, id names, bounds, alphas, paddings, backgrounds), glass and
  Telegram state, theme, app version. View text/content descriptions are
  never read, so no video titles, history or account data.


## BOS v2.8.2 — YouTube dark night app icon (2026-12-27)
- New default-on resource patch: red play at original size/colour on Brave/Phone dark gradient filling the whole icon to the mask edges, white triangle/background fade to transparent so gradient shows through, HQ supersampling, legacy night PNG gradient to edges, no monochrome night layer. Day icon untouched. Cosmetic only: no hosts, permissions, trackers or data collection. Not device-tested.

## BOS v2.8.3 — YouTube night icon triangle gradient (2026-12-27)
Device verdict on BOS 1.0.67: dark gradient background correct, white
triangle stayed white. Fix: flood fill separates outer baked white
background (transparent, gradient layer fills mask) from the triangle
inside the red play; triangle pixels get the Brave gradient baked in
by canvas height, opaque, like Brave lion gaps. HQ supersampling 4x,
smooth triangle/play edges. Vector foreground fallback recolours white
fills to the gradient mid tone. Day untouched. Cosmetic only, not
device-tested.
