# R8 rules of the watch app (release builds; debug builds are not minified). Applied after AGP's
# proguard-android-optimize.txt and the consumer rules of the libraries (Wear Compose, Tiles, ProtoLayout,
# complications, Play services wearable, kotlinx.coroutines). R8 writes mapping.txt, seeds.txt, usage.txt and
# configuration.txt to build/outputs/mapping/<variant>/. Missing classes fail the build.

# Shrinking only, no renaming: the code is open source, and class and method names in watch crash traces stay
# readable. Exact files and line numbers need `retrace` with the mapping.txt of that build (see app/proguard-rules.pro).
-dontobfuscate
-keepattributes SourceFile,LineNumberTable,*Annotation*,Signature,InnerClasses,EnclosingMethod,Exceptions

# Our own code (app.fieldtick.wear and the shared :core:wearbridge / :core:audiologic modules) is kept whole: tile and
# complication services, the Data Layer listener service, receivers and activities are created by the system from
# manifest names, and keeping every member rules out "removed by R8" bugs. Library code is still shrunk.
-keep class app.fieldtick.** { *; }
