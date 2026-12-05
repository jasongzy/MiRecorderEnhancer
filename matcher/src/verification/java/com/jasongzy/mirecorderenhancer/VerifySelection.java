package com.jasongzy.mirecorderenhancer;

import org.jf.dexlib2.Opcode;
import org.jf.dexlib2.dexbacked.DexBackedMethod;
import org.jf.dexlib2.dexbacked.instruction.DexBackedInstruction;
import org.jf.dexlib2.iface.Method;
import org.jf.dexlib2.iface.instruction.Instruction;
import org.jf.dexlib2.iface.instruction.ReferenceInstruction;
import org.jf.dexlib2.iface.reference.MethodReference;
import org.jf.dexlib2.immutable.ImmutableMethod;
import org.jf.dexlib2.immutable.ImmutableMethodImplementation;
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction11x;
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction35c;
import org.jf.dexlib2.immutable.reference.ImmutableMethodReference;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

public final class VerifySelection {
    public static void main(String[] args) throws Exception {
        check("7.8.9.3-bc34f3e22", "Ln1/a;", "t", "W");
        check("7.8.9.9-643c0d7ef", "LK1/d;", "k", "I");
        check("8.2.0-99d630057", "LM1/c;", "i", "F");
    }

    private static void check(String build, String owner, String toggle, String expectedGetter) throws Exception {
        var paths = List.of("build/hosts/" + build + "/Recorder.apk");
        var dex = new DexIndex(paths, SelectionMatcher.LITERALS);
        var baseline = SelectionMatcher.match(dex);
        if (!expectedGetter.equals(baseline.get("selectedRecords")) || !baseline.containsKey("recordAt")) {
            throw new AssertionError(build + " " + baseline);
        }
        DexBackedInstruction branch = null;
        for (var insn : method(dex, owner, toggle).getImplementation().getInstructions()) {
            if (insn.getOpcode() == Opcode.IF_EQZ) branch = (DexBackedInstruction) insn;
            if (insn instanceof ReferenceInstruction ref && ref.getReference() instanceof MethodReference call
                    && call.getName().equals("put")) break;
        }
        if (branch == null) throw new AssertionError(build + ": missing fixture branch");
        int offset = branch.instructionStart;
        byte[] bytes = branch.dexFile.getDataBuffer().getBuf();
        byte[] original = Arrays.copyOfRange(bytes, offset, offset + 4);
        try {
            bytes[offset] = 0x29; // goto/16 to the uncheck path
            bytes[offset + 1] = 0;
            requireSingleOnly(dex, baseline, build + " always unchecked");
            Arrays.fill(bytes, offset, offset + 4, (byte) 0); // two nops fall through to the check path
            requireSingleOnly(dex, baseline, build + " always checked");
        } finally {
            System.arraycopy(original, 0, bytes, offset, original.length);
        }
        if (build.startsWith("7.8.9.9")) {
            rejectExtraRecords(dex);
            replaceSelectionWithAllRecords(dex);
            requireSingleOnly(dex, baseline, build + " all recordings");
        }
        var anchors = new java.util.HashSet<>(SelectionMatcher.LITERALS);
        anchors.remove("updateMenu");
        var missingUpdate = SelectionMatcher.match(new DexIndex(paths, anchors));
        if (!expectedGetter.equals(missingUpdate.get("selectedRecords")) || missingUpdate.containsKey("updateSelection")) {
            throw new AssertionError(build + " missing updateMenu " + missingUpdate);
        }
        System.out.println(build + " passed");
    }

    private static void rejectExtraRecords(DexIndex dex) {
        Method getter = method(dex, "LL1/y;", "I");
        var impl = getter.getImplementation();
        var body = new ArrayList<Instruction>();
        impl.getInstructions().forEach(body::add);
        var ret = body.remove(body.size() - 1);
        // Insert result.addAll(this.O()) at the original loop exit. v1 is the result, p0 is v7.
        body.add(new ImmutableInstruction35c(Opcode.INVOKE_VIRTUAL, 1, 7, 0, 0, 0, 0, method(dex, "LL1/y;", "O")));
        body.add(new ImmutableInstruction11x(Opcode.MOVE_RESULT_OBJECT, 0));
        body.add(new ImmutableInstruction35c(Opcode.INVOKE_VIRTUAL, 2, 1, 0, 0, 0, 0, new ImmutableMethodReference(
                "Ljava/util/ArrayList;", "addAll", List.of("Ljava/util/Collection;"), "Z")));
        body.add(ret);
        var mixed = new ImmutableMethod(getter.getDefiningClass(), getter.getName(), getter.getParameters(),
                getter.getReturnType(), getter.getAccessFlags(), getter.getAnnotations(), getter.getHiddenApiRestrictions(),
                new ImmutableMethodImplementation(impl.getRegisterCount(), body, impl.getTryBlocks(), impl.getDebugItems()));
        if (SelectionMatcher.checkedRecords(dex, mixed)) throw new AssertionError("Selected getter also returns all records");
    }

    private static void replaceSelectionWithAllRecords(DexIndex dex) {
        var selected = method(dex, "LL1/y;", "I");
        int all = ((DexBackedMethod) method(dex, "LL1/y;", "O")).getMethodIndex();
        for (var insn : method(dex, "Lo1/B;", "onActionItemClicked").getImplementation().getInstructions()) {
            if (insn instanceof ReferenceInstruction ref && selected.equals(ref.getReference())) {
                var original = (DexBackedInstruction) insn;
                byte[] bytes = original.dexFile.getDataBuffer().getBuf();
                bytes[original.instructionStart + 2] = (byte) all;
                bytes[original.instructionStart + 3] = (byte) (all >>> 8);
            }
        }
    }

    private static Method method(DexIndex dex, String owner, String name) {
        for (var method : dex.classDef(owner).getMethods()) {
            if (method.getName().equals(name)) return method;
        }
        throw new AssertionError("Missing fixture method " + owner + name);
    }

    private static void requireSingleOnly(DexIndex dex, Map<String, String> baseline, String fixture) {
        var result = SelectionMatcher.match(dex);
        if (!baseline.get("recordAt").equals(result.get("recordAt")) || result.containsKey("selectedRecords")) {
            throw new AssertionError(fixture + " " + result);
        }
    }
}
