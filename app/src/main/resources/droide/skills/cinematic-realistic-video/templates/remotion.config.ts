import {Config} from '@remotion/cli/config';

// Render defaults for the cinematic pipeline.
// CLI flags (see scripts/render.sh) still override these when given explicitly.
Config.setVideoImageFormat('jpeg');
Config.setJpegQuality(95);
Config.setCodec('h264');
Config.setCrf(16);
Config.setPixelFormat('yuv420p');
Config.setOverwriteOutput(true);
Config.setConcurrency(4);
Config.setChromiumOpenGlRenderer('egl');
// Optional: hardcode the browser path if you don't pass --browser-executable
// Config.setBrowserExecutable('/path/ke/WORK_DIR/chrome153/chrome-headless-shell-linux-arm64/chrome-headless-shell');
