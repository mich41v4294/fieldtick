# R8 rules of the phone app (release builds; debug builds are not minified). Applied after AGP's
# proguard-android-optimize.txt and the consumer rules every library ships (Room, WorkManager, kotlinx.serialization,
# Compose, Glance, MapLibre, OkHttp, HiveMQ, RxJava, Dagger, usb-serial-for-android, Play services, Car App, CameraX).
# R8 writes mapping.txt, seeds.txt (what was kept), usage.txt (what was removed) and configuration.txt (all merged
# rules) to build/outputs/mapping/<variant>/ for every minified build. Missing classes fail the build; every
# -dontwarn below says why the class is safe to be absent.

# ---- Shrinking only, no renaming -----------------------------------------------------------------------------------
# FieldTick is open source, so renaming hides nothing; class and method names in crash reports and the bug-report
# sheet stay readable, and nothing that looks a class or member up by name can break. R8 still moves code (inlining,
# merged lambdas) and writes "r8-map-id-..." as the source file, so exact files and line numbers need
# `retrace` with the mapping.txt of that build (attached to every GitHub release, see docs/RELEASING.md).
-dontobfuscate
-keepattributes SourceFile,LineNumberTable,*Annotation*,Signature,InnerClasses,EnclosingMethod,Exceptions

# ---- Our own code: kept whole ------------------------------------------------------------------------------------
# Every class and member under app.fieldtick (the app and all :core / :feature modules) stays as written. The code is
# full of entry points R8 cannot see on its own: manifest components of several source sets, WorkManager workers
# created by class name, Glance widget receivers, Quick Settings tiles, the Car App service, Room databases and their
# generated _Impl classes, kotlinx.serialization serializers of polymorphic types, enum valueOf() in stored
# preferences and backup files. Keeping it all costs a few MB (our code is a small part of the dex) and rules out a
# whole class of "removed by R8" bugs. R8 still removes unused library code, which is where the size is.
-keep class app.fieldtick.** { *; }

# ---- HiveMQ MQTT client (core/integration-mqtt) -------------------------------------------------------------------
# Netty and JCTools read and write fields through sun.misc.Unsafe / Atomic*FieldUpdater, looking the field up by its
# name (e.g. JCTools' fieldOffset(Class, "producerIndex")). R8 cannot see those uses and would remove or merge the
# fields, which breaks the MQTT link at run time only. The HiveMQ client documents these two rules for Android.
# -keepclassmembers keeps the members of the classes that are used anyway; unused Netty / JCTools classes still go.
-keepclassmembers class io.netty.** { *; }
-keepclassmembers class org.jctools.** { *; }

# Optional dependencies of HiveMQ / Netty that are not on the classpath (HiveMQ declares them optional). They are absent
# from the debug build in exactly the same way; R8 only reports what plain dexing ignores. Each use is guarded at run
# time, or is a feature FieldTick never configures:
# - Linux epoll native transport: HiveMQ probes Class.forName("io.netty.channel.epoll.Epoll") and uses NIO without it.
-dontwarn io.netty.channel.epoll.**
# - MQTT over WebSocket (netty-codec-http) and proxies (netty-handler-proxy): only reached through
#   MqttClientBuilder.webSocketConfig() / transportConfig().proxyConfig(), which core/integration-mqtt never calls.
-dontwarn io.netty.handler.codec.http.**
-dontwarn io.netty.handler.proxy.**
# - netty-tcnative (OpenSSL through JNI): Netty's OpenSsl class probes for it in a try/catch and falls back to the
#   platform JDK SSLEngine, which is what TLS MQTT uses on Android.
-dontwarn io.netty.internal.tcnative.**
# - Jetty ALPN / NPN boot-classpath agents of old desktop JDKs: Netty only touches them when they were put on the boot
#   class path; never on Android.
-dontwarn org.eclipse.jetty.alpn.**
-dontwarn org.eclipse.jetty.npn.**
# - Logging back ends: Netty's InternalLoggerFactory and HiveMQ's InternalLoggerFactory probe for SLF4J, Log4j 2 and
#   Log4j 1 by class name and fall back to java.util.logging / no logging when they are absent.
-dontwarn org.slf4j.**
-dontwarn org.apache.logging.log4j.**
-dontwarn org.apache.log4j.**
# - BlockHound (a JVM test agent that detects blocking calls): netty-common ships its integration class and a
#   META-INF/services entry for it. Only BlockHound itself loads that service, and BlockHound is never in an Android app.
-dontwarn reactor.blockhound.**
