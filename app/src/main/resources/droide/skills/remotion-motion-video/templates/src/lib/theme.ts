/** Design tokens. Change these per project (brand colour, fonts) instead of hard-coding in scenes. */
export const FONT = {
  display: "'Inter', system-ui, sans-serif", // weights 800/900 for headlines
  ui: "'Inter', system-ui, sans-serif", // 400/600 for UI and body
  impact: "'Anton', 'Inter', sans-serif", // condensed slams, numbers
  mono: "'JetBrains Mono', ui-monospace, monospace", // code, terminal
  emoji: "'Noto Color Emoji', 'Apple Color Emoji', sans-serif",
};

export const COLOR = {
  ink: '#07090D',
  ink2: '#11141A',
  paper: '#F2F1EC',
  white: '#FFFFFF',
  muted: '#8C95A8',
  accent: '#2F7BFF', // brand colour: replace with the real one
  accent2: '#FF4D6D',
  ok: '#37D67A',
};

/** Dark code theme (generic). Sample the real app's colours from a screenshot when showing its UI. */
export const CODE = {
  bg: '#16171C',
  bar: '#1C1E25',
  sep: '#2A2D36',
  text: '#E8E9EE',
  lineNo: '#6E737C',
  keyword: '#ED4560',
  fn: '#C099ED',
  string: '#77BCF9',
  number: '#F5B35C',
  comment: '#6A7380',
  punct: '#ED4560',
  activeLine: 'rgba(255,255,255,0.05)',
  cursor: '#4A9DF8',
  selection: 'rgba(74,157,248,0.28)',
};
