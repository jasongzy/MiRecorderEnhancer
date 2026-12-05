package com.jasongzy.mirecorderenhancer;

import org.jf.dexlib2.Opcode;
import org.jf.dexlib2.dexbacked.DexBackedDexFile;
import org.jf.dexlib2.dexbacked.instruction.DexBackedInstruction;
import org.jf.dexlib2.iface.ClassDef;
import org.jf.dexlib2.iface.Method;
import org.jf.dexlib2.iface.instruction.Instruction;
import org.jf.dexlib2.iface.instruction.ReferenceInstruction;
import org.jf.dexlib2.iface.reference.MethodReference;
import org.jf.dexlib2.iface.reference.Reference;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.zip.ZipFile;

final class DexIndex {
    private final Map<String, ClassDef> classes = new HashMap<>();
    private final Map<String, List<Method>> literals = new HashMap<>();

    DexIndex(List<String> apkPaths, Set<String> anchors) throws IOException {
        for (String path : apkPaths) {
            try (ZipFile apk = new ZipFile(path)) {
                for (var entry : Collections.list(apk.entries())) {
                    if (!entry.getName().matches("classes(?:[2-9]|[1-9][0-9]+)?\\.dex")) continue;
                    try (InputStream stream = apk.getInputStream(entry)) {
                        index(new DexBackedDexFile(null, stream.readAllBytes()), anchors);
                    }
                }
            }
        }
    }

    private void index(DexBackedDexFile dex, Set<String> anchors) throws IOException {
        Map<Integer, String> wanted = new HashMap<>();
        for (String literal : anchors) {
            int id = Collections.binarySearch(dex.getStringSection(), literal);
            if (id >= 0) wanted.put(id, literal);
        }
        for (ClassDef cls : dex.getClasses()) {
            if (classes.put(cls.getType(), cls) != null) throw new IOException("Duplicate DEX class " + cls.getType());
            if (wanted.isEmpty()) continue;
            for (Method method : cls.getMethods()) {
                var body = method.getImplementation();
                if (body == null) continue;
                Set<String> seen = null;
                for (Instruction insn : body.getInstructions()) {
                    if (insn.getOpcode() != Opcode.CONST_STRING && insn.getOpcode() != Opcode.CONST_STRING_JUMBO) continue;
                    int operand = ((DexBackedInstruction) insn).instructionStart + 2;
                    int id = insn.getOpcode() == Opcode.CONST_STRING ? dex.getDataBuffer().readUshort(operand)
                            : dex.getDataBuffer().readSmallUint(operand);
                    String literal = wanted.get(id);
                    if (literal == null) continue;
                    if (seen == null) seen = new HashSet<>();
                    if (seen.add(literal)) literals.computeIfAbsent(literal, key -> new ArrayList<>()).add(method);
                }
            }
        }
    }

    ClassDef classDef(String descriptor) { return classes.get(descriptor); }

    List<Method> usingString(String literal) { return literals.getOrDefault(literal, List.of()); }

    static Reference reference(Instruction i) {
        return i instanceof ReferenceInstruction r ? r.getReference() : null;
    }

    static boolean signature(MethodReference m, String result, String... parameters) {
        return m.getReturnType().equals(result) && m.getParameterTypes().equals(List.of(parameters));
    }

    static List<Instruction> instructions(Method m) {
        List<Instruction> result = new ArrayList<>();
        if (m.getImplementation() != null) m.getImplementation().getInstructions().forEach(result::add);
        return result;
    }

    static ClassDef type(DexIndex dex, String descriptor) {
        ClassDef result = dex.classDef(descriptor);
        require(result != null);
        return result;
    }

    static <T> T one(Iterable<? extends T> items, Predicate<T> match) {
        T result = null;
        for (T item : items) {
            if (!match.test(item)) continue;
            require(result == null);
            result = item;
        }
        require(result != null);
        return result;
    }

    static void require(boolean condition) {
        if (!condition) throw new IllegalStateException();
    }
}
