Hostile natives jar: native-libs.sha256 is a valid checksum manifest for libtest.so followed by 2 MB of comment padding (compresses to almost nothing in the jar).
Attack: zip entry inflating past any sane manifest size is read whole into memory by isUsableJar (readAllBytes).
Expected: NativeDownloader.isUsableJar(jar, "test-xyz") is false (manifests are capped at 1 MB); the same jar without the padding is usable. Inspect with: unzip -l padded-manifest.jar
