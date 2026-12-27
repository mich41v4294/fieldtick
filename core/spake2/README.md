# :core:spake2

Pure-JVM, dependency-free SPAKE2 over edwards25519, BoringSSL-compatible (the variant `adb pair` speaks).
Used by `:core:adb` (sideload builds only) and `:core:group` (all builds: typed join codes), so the Google Play
build needs this module but never the rest of `:core:adb`. Not constant time; see the class comment.
