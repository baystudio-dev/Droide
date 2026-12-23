import {Config} from '@remotion/cli/config';

// Defaults for every render; CLI flags in scripts/render.sh override them.
Config.setVideoImageFormat('jpeg');
Config.setJpegQuality(92);
Config.setCodec('h264');
Config.setCrf(18);
Config.setPixelFormat('yuv420p');
Config.setOverwriteOutput(true);
Config.setConcurrency(4);
Config.setChromiumOpenGlRenderer('egl');
// Config.setBrowserExecutable('/path/to/chrome-headless-shell'); // or pass --browser-executable
