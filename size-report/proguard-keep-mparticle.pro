# Simulates partner apps that keep com.mparticle.** wholesale so R8 retains
# MParticle$Navigation and NavigationScreenBridge and resolves their optional
# compileOnly references (failing the build if any -dontwarn rule is missing).
-keep class com.mparticle.** { *; }
