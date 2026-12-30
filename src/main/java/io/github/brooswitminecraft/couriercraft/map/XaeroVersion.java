package io.github.brooswitminecraft.couriercraft.map;

import java.util.Set;

/**
 * The exact Xaero's Minimap versions the marks are shown on. What they use there isn't documented, so any other version,
 * a newer one or a prerelease too, may have changed it: add one here only after trying it in a real client.
 */
final class XaeroVersion {
    private static final Set<String> KNOWN = Set.of("26.6.0");

    private XaeroVersion() {}

    static boolean supported(String version) {
        return KNOWN.contains(version);
    }
}
