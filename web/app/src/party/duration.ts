import type { Track } from '@/data/music/types';

/** How far short of the catalog's length the decoder's figure may fall and still be the whole song. */
const SHORT_DURATION_SLACK_MS = 10_000;

/**
 * The song's length to tell the party: the decoder's figure when it is the whole song, else
 * what the row claimed. Fork: a stream can report less than the whole song while it loads
 * (for a moment or for good); sent as the length, it froze the phone's progress bar there.
 */
export function wholeDurationMs(track: Track, playerDurationMs: number): number | null {
  const catalogMs = track.durationSec ? track.durationSec * 1000 : null;
  const player = Number.isFinite(playerDurationMs) && playerDurationMs > 0 ? Math.round(playerDurationMs) : null;
  if (player === null) return catalogMs;
  if (catalogMs !== null && player < catalogMs - SHORT_DURATION_SLACK_MS) return catalogMs;
  return player;
}
