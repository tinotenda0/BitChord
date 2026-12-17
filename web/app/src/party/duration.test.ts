import { describe, expect, it } from 'vitest';
import type { Track } from '@/data/music/types';
import { wholeDurationMs } from './duration';

const track = (durationSec: number | null) => ({ videoId: 'v', title: 't', artists: [], durationSec }) as unknown as Track;

describe('wholeDurationMs', () => {
  it("takes the decoder's figure when it is the whole song", () => {
    expect(wholeDurationMs(track(242), 241_800)).toBe(241_800);
  });

  it('falls back to the catalog while the stream has only part of the song', () => {
    expect(wholeDurationMs(track(242), 73_000)).toBe(242_000);
  });

  it('uses the catalog when the decoder has nothing yet', () => {
    expect(wholeDurationMs(track(242), Number.NaN)).toBe(242_000);
    expect(wholeDurationMs(track(242), Number.POSITIVE_INFINITY)).toBe(242_000);
  });

  it("trusts the decoder when the catalog doesn't know", () => {
    expect(wholeDurationMs(track(null), 73_000)).toBe(73_000);
    expect(wholeDurationMs(track(null), 0)).toBeNull();
  });
});
