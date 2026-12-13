# Standalone Camera port

Separate Android package `dev.idroid.camera`; it does not start iDroid, the iOS guest, CameraLink, or the guest camera socket. This first executable milestone uses Android Camera2 directly for live preview, front/rear switching, flash, JPEG capture, and saving to `DCIM/Camera` via MediaStore.

The guest `ISP.mediacapture` cannot be loaded as an Android library: it depends on iOS CoreMedia, FigCapture, and IOKit. This is clean-room Android code and includes no Apple binaries, firmware assets, private frameworks, or copied Apple source.

Build with `scripts/build-camera-standalone.sh`; output is `build/apk/camera-standalone/camera-standalone.apk`.
