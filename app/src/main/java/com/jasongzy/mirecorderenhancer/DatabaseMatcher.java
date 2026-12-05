package com.jasongzy.mirecorderenhancer;

import org.jf.dexlib2.Opcode;
import org.jf.dexlib2.iface.Method;
import org.jf.dexlib2.iface.reference.MethodReference;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class DatabaseMatcher {
    static final String LITERAL = "record.db";

    private DatabaseMatcher() {}

    static Map<String, String> match(DexIndex dex) {
        var provider = dex.classDef("Lcom/android/soundrecorder/database/RecorderProvider;");
        if (provider == null) return Map.of();
        Set<String> helpers = new HashSet<>();
        for (Method anchor : dex.usingString(LITERAL)) {
            var helper = dex.classDef(anchor.getDefiningClass());
            if ("Landroid/database/sqlite/SQLiteOpenHelper;".equals(helper.getSuperclass())) helpers.add(helper.getType());
        }
        Set<MethodReference> used = new HashSet<>();
        for (Method method : provider.getMethods()) {
            if (!method.getName().equals("query") || method.getImplementation() == null) continue;
            for (var instruction : method.getImplementation().getInstructions()) {
                if (instruction.getOpcode() == Opcode.INVOKE_STATIC && DexIndex.reference(instruction) instanceof MethodReference call
                        && helpers.contains(call.getDefiningClass()) && call.getReturnType().equals(call.getDefiningClass())
                        && call.getParameterTypes().equals(List.of("Landroid/content/Context;"))) {
                    used.add(call);
                }
            }
        }
        if (used.size() != 1) return Map.of();
        MethodReference factory = used.iterator().next();
        return Map.of("db.helper", factory.getDefiningClass(), "db.factory", factory.getName());
    }
}
