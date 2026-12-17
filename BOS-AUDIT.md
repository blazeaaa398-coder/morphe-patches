# BOS fork audit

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
