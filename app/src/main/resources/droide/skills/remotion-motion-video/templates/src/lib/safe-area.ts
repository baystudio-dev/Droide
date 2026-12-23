/**
 * Safe areas for vertical social video (TikTok, Reels, Shorts).
 * Numbers are for a 1080-wide frame; they scale with width. The app UI covers:
 *  - top ~8 % (status bar, "Following | For You", search)
 *  - bottom ~22 % (caption, sound name, nav bar)
 *  - right ~13 % (like / comment / share buttons)
 * Keep headlines, lyrics and CTAs inside the safe box. Decorative motion may bleed out.
 */
export type Box = {top: number; bottom: number; left: number; right: number};

export const safeArea = (width: number, height: number): Box => {
  const k = width / 1080;
  const tall = height / width > 2.0; // 1080x2400 phones: more room top & bottom
  return {
    top: Math.round((tall ? 210 : 160) * k),
    bottom: Math.round((tall ? 520 : 420) * k),
    left: Math.round(64 * k),
    right: Math.round(150 * k),
  };
};

/** Usable rectangle inside the safe area. */
export const safeRect = (width: number, height: number) => {
  const s = safeArea(width, height);
  return {x: s.left, y: s.top, w: width - s.left - s.right, h: height - s.top - s.bottom};
};
