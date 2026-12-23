import React from 'react';
import {Composition} from 'remotion';
import {CinematicFilm, type CinematicFilmProps} from './Video';

// ---------------------------------------------------------------------------
// Default props = contoh film "ROSSO CORSA — The Art of Speed".
// Ganti teks/specs/acts di sini; plate ada di public/frames/frame-0000.jpg …
// ---------------------------------------------------------------------------
export const filmProps: CinematicFilmProps = {
  title: 'ROSSO CORSA',
  subtitle: 'The Art of Speed',
  kicker: 'Ferrari 599 GTB Fiorano · 6.0 V12 · 620 CV',
  quote: 'Dove la materia diventa movimento.',
  kineticWords: ['VELOCITÀ', 'FORZA', 'CUORE', 'ROSSO.'],
  details: [
    {index: '01', label: 'CERCHIO', note: 'Ruota forgiata da 20 pollici. Disco carboceramico, pinza gialla, cinque razze tese come corde.'},
    {index: '02', label: 'LUCE', note: 'Proiettore bi-xeno sotto una lente di cristallo. Il fascio taglia la foschia in diagonale.'},
    {index: '03', label: 'FUOCO', note: 'Quattro terminali d’acciaio, estrattore in carbonio, luce posteriore che sanguina sul muro.'},
  ],
  specs: [
    {k: 'Motore', v: '6.0 V12 · 620 CV'},
    {k: '0–100 km/h', v: '3.7 s'},
    {k: 'Peso', v: '1.585 kg'},
    {k: 'Velocità max', v: '330 km/h'},
  ],
  acts: [
    {from: 0, to: 104, index: '01', label: 'ACCENSIONE'},
    {from: 105, to: 239, index: '02', label: 'RIVELAZIONE'},
    {from: 240, to: 374, index: '03', label: 'DETTAGLI'},
    {from: 375, to: 509, index: '04', label: 'VELOCITÀ'},
    {from: 510, to: 629, index: '05', label: 'EMOZIONE'},
    {from: 630, to: 719, index: '06', label: 'IL FINALE'},
  ],
  framesDir: 'frames',
  framePrefix: 'frame-',
  audioSrc: 'audio/rosso-corsa.wav',
  accent: '#ff3b1a',
  bar: 106,
  flashFrames: [64, 105, 240, 375, 510, 630],
  cutFrames: [105, 240, 290, 335, 375, 510, 630],
  fadeOutFrom: 702,
  totalFrames: 720,
};

export const RemotionRoot: React.FC = () => {
  return (
    <Composition
      id="CinematicFilm"
      component={CinematicFilm}
      durationInFrames={filmProps.totalFrames}
      fps={30}
      width={1920}
      height={1080}
      defaultProps={filmProps}
    />
  );
};
