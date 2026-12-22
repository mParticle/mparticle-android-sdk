# Rokt owns its runtime entry-point rules in its AAR. Core/kit-base preserve this
# kit's discovery name/constructor and the advertising-ID reflection they perform.
-keep,allowshrinking class com.mparticle.kits.Rokt {
    public void selectPlacementsForWrapperRoute(java.lang.String, java.util.Map, java.util.Map, java.util.Map, com.rokt.roktsdk.RoktConfig, java.lang.String);
}
