# What R8 may drop is decided from here and from the manifest. Names stay, for the Rust glass and readable crashes.
-dontobfuscate
-keepclasseswithmembernames class * { native <methods>; }
# EnumMap finds an enum's values by reflection.
-keepclassmembers enum * { public static **[] values(); public static ** valueOf(java.lang.String); }
