## Summary

- Describe what changed across `core/`, `macos/`, or `android/`.

## Verification

- [ ] `python3 -m unittest discover -s core/tests -v` passes
- [ ] macOS `AirBridge.app` builds cleanly
- [ ] `./gradlew test assembleDebug assembleRelease` passes in `android/`
