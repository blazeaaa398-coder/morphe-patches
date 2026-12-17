# BOS fork audit

- Discord Rich Presence is NOT selected by default in this fork. It sends
  playing video/song metadata to Discord, so enabling it is a conscious choice.
- SponsorBlock and DeArrow contact their own servers when enabled. Keep them
  only if that trade-off is wanted; they are not hidden trackers.
- Patch only original APKs from APKMirror. Audit every upstream diff before
  merging it into this fork.
