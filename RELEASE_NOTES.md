Retain playback when reopening GrooveDL

- Restore the queue, current occurrence/track, playhead position, shuffle order and repeat setting after the app process is stopped.
- Closing and reopening the screen reconnects to the existing player without replacing or restarting live playback.
- After a cold restart, the saved session is paused and ready to resume; pressing Play resolves a fresh Tido stream at the saved position.
- Queue edits, seeks and pauses save immediately in the background. Active playback checkpoints every five seconds.
- Clearing the queue stays cleared after restart, including when an older Last queue list exists.
- The first upgrade can recover the old Last queue list, but earlier builds did not store its current index or position.
- Builds are now available through Settings → App updates (enable Preview builds for alpha releases).

- Lyrics and playback now share one login-renewal path, preventing concurrent token-rotation failures.
- If playback fails, tap the quality pill in Now Playing for the provider's safe error details.
