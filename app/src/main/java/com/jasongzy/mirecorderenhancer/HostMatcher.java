package com.jasongzy.mirecorderenhancer;

import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

final class HostMatcher {
    private HostMatcher() {}

    static Map<String, String> match(List<String> paths) throws IOException {
        var anchors = new HashSet<>(SelectionMatcher.LITERALS);
        anchors.addAll(AsrMatcher.LITERALS);
        anchors.add(DatabaseMatcher.LITERAL);
        anchors.addAll(CancellationMatcher.LITERALS);
        var dex = new DexIndex(paths, anchors);
        var bindings = new HashMap<>(SelectionMatcher.match(dex));
        bindings.putAll(AsrMatcher.match(dex));
        bindings.putAll(DatabaseMatcher.match(dex));
        bindings.putAll(CancellationMatcher.match(dex));
        return bindings;
    }
}
