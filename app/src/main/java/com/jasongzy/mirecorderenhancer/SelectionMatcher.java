package com.jasongzy.mirecorderenhancer;

import org.jf.dexlib2.Opcode;
import org.jf.dexlib2.iface.ClassDef;
import org.jf.dexlib2.iface.Method;
import org.jf.dexlib2.iface.instruction.FiveRegisterInstruction;
import org.jf.dexlib2.iface.instruction.Instruction;
import org.jf.dexlib2.iface.instruction.NarrowLiteralInstruction;
import org.jf.dexlib2.iface.instruction.OffsetInstruction;
import org.jf.dexlib2.iface.instruction.OneRegisterInstruction;
import org.jf.dexlib2.iface.instruction.ReferenceInstruction;
import org.jf.dexlib2.iface.instruction.RegisterRangeInstruction;
import org.jf.dexlib2.iface.instruction.SwitchPayload;
import org.jf.dexlib2.iface.instruction.ThreeRegisterInstruction;
import org.jf.dexlib2.iface.instruction.TwoRegisterInstruction;
import org.jf.dexlib2.iface.reference.FieldReference;
import org.jf.dexlib2.iface.reference.MethodReference;
import org.jf.dexlib2.iface.reference.Reference;
import org.jf.dexlib2.iface.reference.TypeReference;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

import static com.jasongzy.mirecorderenhancer.DexIndex.instructions;
import static com.jasongzy.mirecorderenhancer.DexIndex.reference;
import static com.jasongzy.mirecorderenhancer.DexIndex.signature;

final class SelectionMatcher {
    private static final String RECORD = "Lcom/android/soundrecorder/RecordFileInfo;";
    private static final String MENU_INFO = "Landroid/view/ContextMenu$ContextMenuInfo;";
    private static final String MISSING_RECORD = "onCreateContextMenu: getItem(pos) due to fileInfo is null！";
    private static final String EMPTY_SELECTION = "checkedItems returns empty";
    private static final String UPDATE_MENU = "updateMenu";
    static final Set<String> LITERALS = Set.of(MISSING_RECORD, EMPTY_SELECTION, UPDATE_MENU);

    private SelectionMatcher() {}

    static Map<String, String> match(DexIndex dex) {
        Map<String, String> single = single(dex);
        Map<String, String> batch = batch(dex);
        Map<String, String> result = new HashMap<>(single);
        for (var entry : batch.entrySet()) {
            String previous = result.put(entry.getKey(), entry.getValue());
            if (previous != null && !previous.equals(entry.getValue())) {
                return Map.of();
            }
        }
        return result;
    }

    private static Map<String, String> single(DexIndex dex) {
        Method create = unique(dex.usingString(MISSING_RECORD),
                m -> m.getName().equals("onCreateContextMenu") && signature(m, "V", "Landroid/view/ContextMenu;",
                        "Landroid/view/View;", MENU_INFO));
        if (create == null) return Map.of();
        String fragment = create.getDefiningClass();
        Method select = unique(dex.classDef(fragment).getMethods(), m -> m.getName().equals("onContextItemSelected")
                && signature(m, "Z", "Landroid/view/MenuItem;"));
        Set<MethodReference> calls = refs(select, MethodReference.class, null);
        Set<MethodReference> createCalls = refs(create, MethodReference.class, null);
        MethodReference recordAt = unique(createCalls,
                m -> signature(m, RECORD, "I") && calls.contains(m));
        TypeReference info = unique(refs(create, TypeReference.class, Opcode.CHECK_CAST), type -> {
            ClassDef cls = dex.classDef(type.getType());
            return cls != null && cls.getInterfaces().contains(MENU_INFO);
        });
        if (recordAt == null || info == null) return Map.of();
        FieldReference adapter = field(create, fragment, recordAt.getDefiningClass());
        FieldReference position = field(create, info.getType(), "I");
        if (position == null) {
            Method getter = unique(dex.classDef(info.getType()).getMethods(),
                    m -> signature(m, "I") && calls.contains(m) && createCalls.contains(m));
            position = field(getter, info.getType(), "I");
        }
        if (adapter == null || position == null) return Map.of();
        return Map.of("fragment", fragment, "adapterField", adapter.getName(), "recordAt", recordAt.getName(),
                "contextInfo", info.getType(), "positionField", position.getName());
    }

    private static Map<String, String> batch(DexIndex dex) {
        Method click = unique(dex.usingString(EMPTY_SELECTION),
                m -> m.getName().equals("onActionItemClicked") && signature(m, "Z", "Landroid/view/ActionMode;",
                        "Landroid/view/MenuItem;"));
        if (click == null) return Map.of();
        String callback = click.getDefiningClass();
        // An adapter can also expose every recording through a second no-argument list getter.
        MethodReference selected = unique(refs(click, MethodReference.class, null), m -> {
            if (!signature(m, "Ljava/util/ArrayList;") && !signature(m, "Ljava/util/List;")) return false;
            Method getter = definition(dex, m);
            return getter != null && checkedRecords(dex, getter);
        });
        if (selected == null) return Map.of();
        FieldReference adapter = unique(refs(click, FieldReference.class, Opcode.IGET_OBJECT),
                f -> f.getType().equals(selected.getDefiningClass()));
        if (adapter == null) return Map.of();
        String fragment = adapter.getDefiningClass();
        FieldReference receiver = field(click, callback, fragment);
        if (receiver == null) return Map.of();
        var result = new HashMap<>(Map.of("fragment", fragment, "adapterField", adapter.getName(), "callback", callback,
                "callbackFragment", receiver.getName(), "selectedRecords", selected.getName()));
        Method update = unique(dex.usingString(UPDATE_MENU),
                m -> m.getDefiningClass().equals(callback) && signature(m, "V"));
        if (update != null) result.put("updateSelection", update.getName());
        return result;
    }

    static boolean checkedRecords(DexIndex dex, Method getter) {
        Set<MethodReference> calls = refs(getter, MethodReference.class, null);
        MethodReference item = unique(calls, m -> m.getDefiningClass().equals(getter.getDefiningClass())
                && signature(m, RECORD, "I"));
        if (item == null || getter.getImplementation() == null || !getter.getImplementation().getTryBlocks().isEmpty()) return false;
        MethodReference keys = unique(calls, m -> signature(m, "[J"));
        Method reader = keys == null ? getter : definition(dex, keys);
        if (reader == null) return false;
        int array = checkedArray(dex, reader, keys != null);
        if (array < 0) return false;
        List<Instruction> body = instructions(getter);
        if (keys != null) {
            int call = callIndex(body, keys);
            if (call < 0 || call + 1 >= body.size() || body.get(call + 1).getOpcode() != Opcode.MOVE_RESULT_OBJECT) return false;
            array = reg(body.get(call + 1));
        }
        int load = opcodeIndex(body, Opcode.AGET_WIDE);
        int lookup = callIndex(body, item);
        if (load < 0 || lookup <= load || ((ThreeRegisterInstruction) body.get(load)).getRegisterB() != array) return false;
        int position = reg(body.get(load));
        if (keys != null) {
            if (lookup != load + 2 || body.get(load + 1).getOpcode() != Opcode.LONG_TO_INT
                    || ((TwoRegisterInstruction) body.get(load + 1)).getRegisterB() != position) return false;
            position = reg(body.get(load + 1));
        } else {
            if (lookup != load + 4 || !(body.get(load + 1) instanceof FiveRegisterInstruction map)
                    || map.getRegisterD() != position || !(reference(body.get(load + 1)) instanceof MethodReference resolve)
                    || !signature(resolve, "I", "J") || !resolve.getDefiningClass().equals(getter.getDefiningClass())
                    || body.get(load + 2).getOpcode() != Opcode.MOVE_RESULT || body.get(load + 3).getOpcode() != Opcode.IF_LTZ
                    || reg(body.get(load + 3)) != reg(body.get(load + 2))) return false;
            position = reg(body.get(load + 2));
        }
        return body.get(lookup) instanceof FiveRegisterInstruction recordAt && recordAt.getRegisterD() == position
                && addsToReturnedList(dex, body, lookup);
    }

    private static int checkedArray(DexIndex dex, Method reader, boolean returnsArray) {
        MethodReference keyAt = unique(refs(reader, MethodReference.class, null), m -> signature(m, "J", "I") && (
                (m.getDefiningClass().equals("Landroid/util/SparseLongArray;") && m.getName().equals("valueAt"))
                || (m.getDefiningClass().equals("Landroid/util/LongSparseArray;") && m.getName().equals("keyAt"))));
        if (keyAt == null) return -1;
        List<Instruction> read = instructions(reader);
        int index = callIndex(read, keyAt);
        if (index < 0 || index + 2 >= read.size() || read.get(index + 1).getOpcode() != Opcode.MOVE_RESULT_WIDE
                || read.get(index + 2).getOpcode() != Opcode.APUT_WIDE || reg(read.get(index + 1)) != reg(read.get(index + 2))) {
            return -1;
        }
        var store = (ThreeRegisterInstruction) read.get(index + 2);
        if (!(read.get(index) instanceof FiveRegisterInstruction keyCall)
                || store.getRegisterC() != keyCall.getRegisterD()) return -1;
        FieldReference source = sourceField(read, index, keyCall.getRegisterC());
        if (source == null || !checkedState(dex, source, keyAt.getDefiningClass())) return -1;
        int array = store.getRegisterB();
        if (returnsArray) {
            Instruction ret = read.get(read.size() - 1);
            if (ret.getOpcode() != Opcode.RETURN_OBJECT || reg(ret) != array) return -1;
        }
        return array;
    }

    private static boolean checkedState(DexIndex dex, FieldReference source, String sparse) {
        ClassDef owner = dex.classDef(source.getDefiningClass());
        if (owner == null) return false;
        return unique(owner.getMethods(), method -> {
            if (!signature(method, "V", "I", "Z", "Z", "Z") || method.getImplementation() == null) return false;
            List<Instruction> body = instructions(method);
            Set<MethodReference> calls = refs(method, MethodReference.class, null);
            if (calls.stream().noneMatch(m -> m.getName().equals("onItemCheckedStateChanged")
                    && signature(m, "V", "Landroid/view/ActionMode;", "I", "J", "Z"))) return false;
            int put = namedCall(body, sparse, "put");
            int delete = namedCall(body, sparse, "delete");
            if (put < 0 || delete <= put || !(body.get(put) instanceof FiveRegisterInstruction add)
                    || !(body.get(delete) instanceof FiveRegisterInstruction remove)
                    || add.getRegisterD() != remove.getRegisterD()
                    || !source.equals(sourceField(body, put, add.getRegisterC()))
                    || !source.equals(sourceField(body, delete, remove.getRegisterC()))) return false;
            if (put + 1 >= delete || body.get(put + 1).getOpcode() != Opcode.GOTO
                    || jumpTarget(body, put + 1) <= delete) return false;
            Set<Integer> checked = new HashSet<>();
            checked.add(method.getImplementation().getRegisterCount() - 3);
            for (int i = 0; i < put; i++) {
                Instruction ins = body.get(i);
                if (ins.getOpcode() == Opcode.IF_EQZ && checked.contains(reg(ins))) {
                    int target = jumpTarget(body, i);
                    if (target > put && target <= delete) return true;
                }
                if (ins.getOpcode().setsRegister()) {
                    boolean isCopy = (ins.getOpcode() == Opcode.MOVE || ins.getOpcode() == Opcode.MOVE_FROM16
                            || ins.getOpcode() == Opcode.MOVE_16) && checked.contains(((TwoRegisterInstruction) ins).getRegisterB());
                    if (isCopy) checked.add(reg(ins)); else checked.remove(reg(ins));
                }
            }
            return false;
        }) != null;
    }

    private static boolean addsToReturnedList(DexIndex dex, List<Instruction> body, int lookup) {
        int optional = namedCall(body, "Ljava/util/Optional;", "ofNullable");
        int consume = namedCall(body, "Ljava/util/Optional;", "ifPresent");
        Instruction ret = body.get(body.size() - 1);
        if (optional != lookup + 2 || consume <= optional + 3 || body.get(lookup + 1).getOpcode() != Opcode.MOVE_RESULT_OBJECT
                || !(body.get(optional) instanceof FiveRegisterInstruction wrap) || wrap.getRegisterC() != reg(body.get(lookup + 1))
                || body.get(optional + 1).getOpcode() != Opcode.MOVE_RESULT_OBJECT
                || !(body.get(consume) instanceof FiveRegisterInstruction present) || present.getRegisterC() != reg(body.get(optional + 1))
                || ret.getOpcode() != Opcode.RETURN_OBJECT || !(body.get(consume - 1) instanceof FiveRegisterInstruction init)
                || !(reference(body.get(consume - 1)) instanceof MethodReference ctor) || !ctor.getName().equals("<init>")
                || init.getRegisterCount() < 2 || init.getRegisterCount() > 3 || init.getRegisterC() != present.getRegisterD()
                || init.getRegisterD() != reg(ret) || !ownsResult(body, consume - 1, reg(ret))) return false;
        ClassDef consumer = dex.classDef(ctor.getDefiningClass());
        if (consumer == null) return false;
        Method accept = unique(consumer.getMethods(), m -> m.getName().equals("accept") && signature(m, "V", "Ljava/lang/Object;"));
        Method constructor = definition(dex, ctor);
        if (accept == null || accept.getImplementation() == null || constructor == null
                || constructor.getImplementation() == null) return false;
        int arrayParam = constructor.getImplementation().getRegisterCount() - ctor.getParameterTypes().size();
        Instruction capture = unique(instructions(constructor), i -> usesRegister(i, arrayParam));
        if (capture == null || capture.getOpcode() != Opcode.IPUT_OBJECT || reg(capture) != arrayParam
                || ((TwoRegisterInstruction) capture).getRegisterB() != arrayParam - 1) return false;
        List<Instruction> code = instructions(accept);
        int start = 0;
        if (init.getRegisterCount() == 3) {
            Instruction discriminator = body.get(consume - 2);
            if (!(discriminator instanceof NarrowLiteralInstruction literal) || reg(discriminator) != init.getRegisterE()) return false;
            int switchIndex = opcodeIndex(code, Opcode.PACKED_SWITCH);
            if (switchIndex < 0) return false;
            int pc = code.subList(0, switchIndex).stream().mapToInt(Instruction::getCodeUnits).sum();
            int payload = address(code, pc + ((OffsetInstruction) code.get(switchIndex)).getCodeOffset());
            if (payload < 0 || !(code.get(payload) instanceof SwitchPayload sw)) return false;
            var arm = unique(sw.getSwitchElements(), e -> e.getKey() == literal.getNarrowLiteral());
            if (arm == null) return false;
            start = address(code, pc + arm.getOffset());
        }
        if (start < 0) return false;
        int param = accept.getImplementation().getRegisterCount() - 1;
        for (int i = start; i < code.size(); i++) {
            Instruction ins = code.get(i);
            if (ins.getOpcode() == Opcode.IGET_OBJECT || ins.getOpcode() == Opcode.CHECK_CAST) continue;
            if (reference(ins) instanceof MethodReference add && add.getDefiningClass().equals("Ljava/util/ArrayList;")
                    && add.getName().equals("add") && ins instanceof FiveRegisterInstruction invoke
                    && invoke.getRegisterD() == param
                    && reference(capture).equals(sourceField(code, i, invoke.getRegisterC()))) {
                return i + 1 < code.size() && code.get(i + 1).getOpcode() == Opcode.RETURN_VOID;
            }
            return false;
        }
        return false;
    }

    private static boolean ownsResult(List<Instruction> code, int capture, int list) {
        int allocation = -1;
        boolean initialized = false;
        for (int i = 0; i < code.size() - 1; i++) {
            Instruction ins = code.get(i);
            if (ins.getOpcode() == Opcode.RETURN_OBJECT) return false;
            if (ins.getOpcode() == Opcode.NEW_INSTANCE && reg(ins) == list
                    && reference(ins) instanceof TypeReference t && t.getType().equals("Ljava/util/ArrayList;")) {
                if (allocation >= 0) return false;
                allocation = i;
            } else if (allocation >= 0 && usesRegister(ins, list)) {
                if (i == capture && initialized) continue;
                if (initialized || i > capture || ins.getOpcode() != Opcode.INVOKE_DIRECT
                        || !(ins instanceof FiveRegisterInstruction call) || call.getRegisterC() != list
                        || !(reference(ins) instanceof MethodReference m) || !m.getDefiningClass().equals("Ljava/util/ArrayList;")
                        || !m.getName().equals("<init>") || !(signature(m, "V") || signature(m, "V", "I"))) return false;
                initialized = true;
            }
        }
        if (!initialized) return false;
        for (int i = 0; i < allocation; i++) {
            if (code.get(i) instanceof OffsetInstruction && jumpTarget(code, i) > allocation) return false;
        }
        return true;
    }

    private static boolean usesRegister(Instruction ins, int register) {
        if (ins instanceof FiveRegisterInstruction call) {
            int[] args = {call.getRegisterC(), call.getRegisterD(), call.getRegisterE(), call.getRegisterF(), call.getRegisterG()};
            for (int i = 0; i < call.getRegisterCount(); i++) if (args[i] == register) return true;
        }
        if (ins instanceof RegisterRangeInstruction range) {
            return register >= range.getStartRegister() && register < range.getStartRegister() + range.getRegisterCount();
        }
        return reg(ins) == register || (ins.getOpcode().setsWideRegister() && reg(ins) + 1 == register)
                || (ins instanceof TwoRegisterInstruction two && two.getRegisterB() == register)
                || (ins instanceof ThreeRegisterInstruction three && three.getRegisterC() == register);
    }

    private static FieldReference sourceField(List<Instruction> code, int before, int register) {
        for (int i = before - 1; i >= 0; i--) {
            Instruction ins = code.get(i);
            if (ins.getOpcode() == Opcode.CHECK_CAST || !ins.getOpcode().setsRegister() || reg(ins) != register) continue;
            return ins.getOpcode() == Opcode.IGET_OBJECT ? (FieldReference) reference(ins) : null;
        }
        return null;
    }

    private static Method definition(DexIndex dex, MethodReference ref) {
        ClassDef owner = dex.classDef(ref.getDefiningClass());
        return owner == null ? null : unique(owner.getMethods(), ref::equals);
    }

    private static int address(List<Instruction> code, int target) {
        int pc = 0;
        for (int i = 0; i < code.size(); i++) {
            if (pc == target) return i;
            pc += code.get(i).getCodeUnits();
        }
        return -1;
    }

    private static int jumpTarget(List<Instruction> code, int index) {
        int offset = code.subList(0, index).stream().mapToInt(Instruction::getCodeUnits).sum();
        return address(code, offset + ((OffsetInstruction) code.get(index)).getCodeOffset());
    }

    private static int callIndex(List<Instruction> code, MethodReference ref) {
        for (int i = 0; i < code.size(); i++) if (ref.equals(reference(code.get(i)))) return i;
        return -1;
    }

    private static int namedCall(List<Instruction> code, String owner, String name) {
        for (int i = 0; i < code.size(); i++) {
            if (reference(code.get(i)) instanceof MethodReference m && m.getDefiningClass().equals(owner)
                    && m.getName().equals(name)) return i;
        }
        return -1;
    }

    private static int opcodeIndex(List<Instruction> code, Opcode opcode) {
        for (int i = 0; i < code.size(); i++) if (code.get(i).getOpcode() == opcode) return i;
        return -1;
    }

    private static int reg(Instruction i) {
        return i instanceof OneRegisterInstruction r ? r.getRegisterA() : -1;
    }

    private static FieldReference field(Method method, String owner, String type) {
        return unique(refs(method, FieldReference.class, type.equals("I") ? Opcode.IGET : Opcode.IGET_OBJECT),
                f -> f.getDefiningClass().equals(owner) && f.getType().equals(type));
    }

    private static <T extends Reference> Set<T> refs(Method method, Class<T> type, Opcode opcode) {
        Set<T> result = new HashSet<>();
        if (method == null || method.getImplementation() == null) return result;
        for (Instruction instruction : method.getImplementation().getInstructions()) {
            if ((opcode == null || instruction.getOpcode() == opcode) && instruction instanceof ReferenceInstruction ref
                    && type.isInstance(ref.getReference())) {
                result.add(type.cast(ref.getReference()));
            }
        }
        return result;
    }

    private static <T> T unique(Iterable<? extends T> values, Predicate<T> matches) {
        T found = null;
        for (T value : values) {
            if (!matches.test(value)) continue;
            if (found != null) return null;
            found = value;
        }
        return found;
    }
}
