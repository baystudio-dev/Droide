import React from 'react';
import {Composition} from 'remotion';
import {LyricVideo, type LyricVideoProps} from './compositions/LyricVideo';
import {MotionGraphic, type MotionGraphicProps} from './compositions/MotionGraphic';
import {PromoAd, promoDuration, type PromoProps} from './compositions/PromoAd';
import beats from './data/beats.json';
import lyrics from './data/lyrics.json';
import promo from './data/promo.json';
import {loadFonts} from './lib/fonts';
import type {Lyrics} from './lib/lyrics';
import type {BeatMap} from './lib/timing';

loadFonts();

const FPS = 30;
const beatMap = beats as BeatMap;

const lyricProps: LyricVideoProps = {
  lyrics: lyrics as Lyrics,
  beats: beatMap,
  audio: 'audio/music.wav',
  plan: ['terminal', 'editor', 'chat-user', 'chat-agent'],
  outro: 14.0,
  name: 'NamaApp',
  tagline: 'Ngoding di mana saja.',
  filename: 'lagu.js',
};

const mgProps: MotionGraphicProps = {
  beats: beatMap,
  music: 'audio/music.wav',
  intro: ['Bikin video', 'yang *bergerak*.'],
  slams: ['CEPAT', 'RAPI', 'TAJAM', 'HIDUP'],
  stat: {to: 98, suffix: '%', label: 'frame tepat di ketukan'},
  points: ['Ketik, bukan tempel', 'Gerak pegas halus', 'Pas di ketukan'],
  lockup: {title: 'Remotion', sub: 'dibuat dengan kode'},
  accent: '#2F7BFF',
};

const promoProps: PromoProps = {...(promo as Omit<PromoProps, 'beats'>), beats: beatMap};

export const RemotionRoot: React.FC = () => (
  <>
    <Composition id="MotionGraphic" component={MotionGraphic} durationInFrames={FPS * 14} fps={FPS} width={1080} height={1920} defaultProps={mgProps} />
    <Composition id="PromoAd" component={PromoAd} durationInFrames={promoDuration()} fps={FPS} width={1080} height={1920} defaultProps={promoProps} />
    <Composition id="LyricVideo" component={LyricVideo} durationInFrames={FPS * 16} fps={FPS} width={1080} height={1920} defaultProps={lyricProps} />
    {/* 20:9 phone-native variant (1080x2400). Same props; layouts read useVideoConfig(). */}
    <Composition id="LyricVideoTall" component={LyricVideo} durationInFrames={FPS * 16} fps={FPS} width={1080} height={2400} defaultProps={lyricProps} />
  </>
);
