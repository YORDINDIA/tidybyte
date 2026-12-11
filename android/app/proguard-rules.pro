# Project-specific R8 rules. Libraries ship their own consumer rules.

# ML Kit reports every detection (feature id, result code, start and end time) to the Play services
# ClientTelemetry service over IPC. Our missing INTERNET permission does not block that (docs/SPIKES.md, SP7b).
# Release builds only: debug builds are not minified and still report.
# The zz* names are obfuscated. After any ML Kit or play-services-mlkit update, rerun the SP7b check,
# because a stale name matches nothing and R8 does not warn.
-assumenosideeffects class com.google.android.gms.internal.mlkit_vision_text_common.zzue { void zzc(int, int, long, long); }
-assumenosideeffects class com.google.android.gms.internal.mlkit_vision_label_bundled.zztf { void zzc(int, int, long, long); }
-assumenosideeffects class com.google.android.gms.internal.mlkit_vision_face_bundled.zzsg { void zzc(int, int, long, long); }
-assumenosideeffects class com.google.android.gms.internal.mlkit_vision_face.zzoe { void zzc(int, int, long, long); }
# Creating the client alone makes Play services bind the telemetry service. With the calls above gone,
# the client is never read, so R8 also drops its creation.
-assumenosideeffects class com.google.android.gms.common.internal.TelemetryLogging { public static *** getClient(...); }

# ComponentDiscovery instantiates ML Kit registrars by name. R8 drops their no-arg constructor without this rule,
# and every ML Kit tool (Text Photos, Smart Categories, Worst Shots) then finds nothing in release.
-keep class * implements com.google.firebase.components.ComponentRegistrar { <init>(); }
