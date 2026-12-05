package com.jasongzy.mirecorderenhancer;

import java.io.IOException;
import java.util.List;
import java.util.TreeMap;

public final class InspectHost {
    public static void main(String[] args) throws IOException {
        if (args.length == 0) throw new IllegalArgumentException("Pass one or more recorder APK paths");
        for (String path : args) {
            System.out.println(path);
            var symbols = HostMatcher.match(List.of(path));
            new TreeMap<>(symbols).forEach((key, value) -> System.out.println("  " + key + " = " + value));
            if (!symbols.keySet().containsAll(List.of("recordAt", "selectedRecords", "updateSelection",
                    "asr.enqueue", "asr.reload", "db.factory", "cancel.owner"))) {
                throw new IllegalStateException("Incomplete match for " + path);
            }
        }
    }
}
